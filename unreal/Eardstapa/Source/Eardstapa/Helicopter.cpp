#include "Helicopter.h"

#include "Components/StaticMeshComponent.h"
#include "Engine/StaticMesh.h"
#include "Materials/MaterialInstanceDynamic.h"
#include "Parts.h"
#include "Place.h"
#include "ProceduralMeshComponent.h"
#include "Vehicle.h"

using namespace Parts;

namespace
{
	/** A cut through the body: where along it, how high its middle is, and half its width and height. */
	struct FRing { double X, Z, W, H; };

	const TArray<FRing> Hull = { { 2.62, -0.36, 0.03, 0.03 }, { 2.5, -0.35, 0.34, 0.26 }, { 2.15, -0.27, 0.62, 0.52 }, { 1.6, -0.12, 0.82, 0.8 }, { 0.8, 0, 0.92, 0.98 },
		{ -0.5, 0, 0.92, 0.96 }, { -1.3, 0.1, 0.7, 0.76 }, { -2, 0.32, 0.4, 0.46 }, { -2.8, 0.46, 0.24, 0.27 }, { -5.2, 0.6, 0.15, 0.17 }, { -6.6, 0.7, 0.1, 0.12 }, { -6.75, 0.7, 0.02, 0.02 } };
	const TArray<FRing> Cowl = { { 0.75, 0.9, 0.05, 0.03 }, { 0.6, 0.95, 0.34, 0.2 }, { 0, 1.02, 0.46, 0.34 }, { -1, 1, 0.46, 0.34 }, { -1.8, 0.88, 0.32, 0.24 }, { -2.1, 0.8, 0.12, 0.1 } };

	const FLinearColor White(0.62f, 0.64f, 0.66f), Blue(0.015f, 0.06f, 0.2f), Metal(0.2f, 0.2f, 0.21f), Black(0.015f, 0.016f, 0.018f), Glass(0.02f, 0.035f, 0.05f);
	const FVector Hub(-0.1, 0, 1.75);
	constexpr double Blade = 5.1;

	double Curve(double A, double B, double C, double D, double T)
	{
		return 0.5 * (2 * B + (C - A) * T + (2 * A - 5 * B + 4 * C - D) * T * T + (3 * B - A - 3 * C + D) * T * T * T);
	}

	/** A point of the skin; the angle goes from the top over the right, in degrees. Out moves it off the skin, in metres. */
	FVector Skin(const TArray<FRing>& Rings, double X, double Angle, double Out = 0)
	{
		int32 I = 0;
		while (I < Rings.Num() - 2 && X < Rings[I + 1].X)
		{
			++I;
		}
		const FRing &B = Rings[I], &C = Rings[I + 1], &A = Rings[FMath::Max(0, I - 1)], &D = Rings[FMath::Min(Rings.Num() - 1, I + 2)];
		const double T = FMath::Clamp((B.X - X) / (B.X - C.X), 0.0, 1.0);
		const double W = FMath::Max(0.01, Curve(A.W, B.W, C.W, D.W, T)) + Out, H = FMath::Max(0.01, Curve(A.H, B.H, C.H, D.H, T)) + Out;
		const double Sin = FMath::Sin(FMath::DegreesToRadians(Angle)), Cos = FMath::Cos(FMath::DegreesToRadians(Angle));
		// A little squarer than an ellipse
		return FVector(X, W * FMath::Sign(Sin) * FMath::Pow(FMath::Abs(Sin), 0.85), Curve(A.Z, B.Z, C.Z, D.Z, T) + H * FMath::Sign(Cos) * FMath::Pow(FMath::Abs(Cos), 0.85));
	}

	/** Part of a skin, from one X back to another and from one angle to another. bInside: to be seen from within. */
	UProceduralMeshComponent* Loft(USceneComponent* Under, int32 Kind, const TArray<FRing>& Rings, double Front, double Back, double From, double To, double Out, const FLinearColor& Colour, const FVector& Middle = FVector::ZeroVector, bool bInside = false)
	{
		const int32 Long = FMath::Max(3, FMath::CeilToInt32((Front - Back) / 0.12)), Round = FMath::Max(2, FMath::CeilToInt32((To - From) / 10));
		TArray<FVector> Vertices, Normals;
		TArray<int32> Corners;
		for (int32 I = 0; I <= Long; ++I)
		{
			for (int32 J = 0; J <= Round; ++J)
			{
				const double X = FMath::Lerp(Front, Back, static_cast<double>(I) / Long), Angle = FMath::Lerp(From, To, static_cast<double>(J) / Round);
				const FVector Here = Skin(Rings, X, Angle, Out);
				const FVector Ahead = Skin(Rings, FMath::Min(X + 0.03, Rings[0].X), Angle, Out) - Skin(Rings, FMath::Max(X - 0.03, Rings.Last().X), Angle, Out);
				const FVector Around = Skin(Rings, X, Angle + 3, Out) - Skin(Rings, X, Angle - 3, Out);
				FVector Normal = (Ahead ^ Around).GetSafeNormal(UE_SMALL_NUMBER, FVector::ForwardVector);
				const FVector Core(X, 0, Skin(Rings, X, 90).Z);
				if ((Normal | (Here - Core)) < 0)
				{
					Normal = -Normal;
				}
				Vertices.Add((Here - Middle) * 100);
				Normals.Add(bInside ? -Normal : Normal);
				if (I > 0 && J > 0)
				{
					const int32 N = Vertices.Num() - 1, L = N - 1, U = N - Round - 1, V = U - 1;
					for (const FIntVector& T : { FIntVector(N, L, U), FIntVector(L, V, U) })
					{
						// The engine sees a corner from the side where (C - A) x (B - A) points
						const bool bRight = (((Vertices[T.Z] - Vertices[T.X]) ^ (Vertices[T.Y] - Vertices[T.X])) | Normals[T.X]) > 0;
						Corners.Append({ T.X, bRight ? T.Y : T.Z, bRight ? T.Z : T.Y });
					}
				}
			}
		}
		UProceduralMeshComponent* Mesh = NewObject<UProceduralMeshComponent>(Under->GetOwner());
		Mesh->SetupAttachment(Under);
		Mesh->SetCollisionEnabled(ECollisionEnabled::NoCollision);
		Mesh->SetCustomDepthStencilValue(Kind);
		Mesh->RegisterComponent();
		Mesh->CreateMeshSection_LinearColor(0, Vertices, Corners, Normals, TArray<FVector2D>(), TArray<FLinearColor>(), TArray<FProcMeshTangent>(), false);
		UMaterialInstanceDynamic* Paint = UMaterialInstanceDynamic::Create(LoadObject<UMaterialInterface>(nullptr, TEXT("/Engine/BasicShapes/BasicShapeMaterial.BasicShapeMaterial")), Mesh);
		Paint->SetVectorParameterValue(TEXT("Color"), Colour);
		Mesh->SetMaterial(0, Paint);
		return Mesh;
	}

	USceneComponent* Axle(USceneComponent* Under, const FVector& At, const FRotator& Turn, Helicopter::FTurning& Turning, double Fast)
	{
		USceneComponent* Axle = NewObject<USceneComponent>(Under->GetOwner());
		Axle->SetupAttachment(Under);
		Axle->SetRelativeLocationAndRotation(At * 100, Turn);
		Axle->RegisterComponent();
		Turning.Parts.Add(Axle);
		Turning.Fast.Add(Fast);
		return Axle;
	}

	void MainRotor(USceneComponent* Under, const FVector& At, Helicopter::FTurning& Turning)
	{
		USceneComponent* Head = Axle(Under, At, FRotator::ZeroRotator, Turning, 1);
		Add(Head, APlace::Vehicle, Drum, FVector::ZeroVector, FVector(0.42, 0.42, 0.12), Metal);
		for (const double Angle : { 0.0, 120.0, 240.0 })
		{
			const FVector Way = FRotator(1.5, Angle, 0).Vector(); // a little upwards, as they carry the weight
			Add(Head, APlace::Wall, Cube, Way * (0.2 + Blade / 2), FVector(Blade - 0.2, 0.27, 0.035), Black, FRotator(1.5, Angle, 0))->SetCastShadow(false);
			for (const double Late : { 4.0, 8.0, 12.0, 16.0 }) // what the eye still sees of it behind it
			{
				Glow(Add(Head, 0, Cube, FRotator(1.5, Angle + Late, 0).Vector() * (0.4 + Blade / 2), FVector(Blade - 0.6, 0.3 + 0.02 * Late, 0.02), Black, FRotator(1.5, Angle + Late, 0)), TEXT("Rotor"), FLinearColor(0.02f, 0.02f, 0.022f));
			}
			Add(Head, APlace::Wall, Cube, Way * (Blade - 0.05), FVector(0.3, 0.275, 0.037), FLinearColor(0.7f, 0.5f, 0.03f), FRotator(1.5, Angle, 0))->SetCastShadow(false); // the tips are yellow
		}
		// The blur of the blades, darker towards the hub where they cover more
		for (const double Wide : { 2 * Blade, 1.35 * Blade, 0.7 * Blade })
		{
			Glow(Add(Under, 0, Drum, At + FVector(0, 0, 0.0035 * Wide), FVector(Wide, Wide, 0.004), Black), TEXT("Rotor"), FLinearColor(0.02f, 0.02f, 0.022f));
		}
	}
}

void Helicopter::Outside(USceneComponent* Under, FTurning& Turning, TArray<TObjectPtr<USceneComponent>>& Lights)
{
	const int32 Cool = APlace::Skin, Hot = APlace::Vehicle; // for the thermal camera
	Loft(Under, Cool, Hull, 2.62, -6.75, 0, 360, 0, White);
	Loft(Under, Cool, Hull, 2.4, -6.6, 98, 262, 0.006, Blue);         // the lower half
	Loft(Under, Cool, Hull, 2.62, 2.42, 0, 360, 0.007, Blue);         // the tip of the nose
	Loft(Under, Hot, Cowl, 0.75, -2.1, 0, 360, 0, Blue);              // engine and gearbox
	// The glass: two panes before the crew, two below their feet, and two doors on each side
	for (const double Side : { -1.0, 1.0 })
	{
		const auto Pane = [&](double Front, double Back, double From, double To)
		{
			Loft(Under, Cool, Hull, Front, Back, Side > 0 ? From : 360 - To, Side > 0 ? To : 360 - From, 0.012, Glass);
		};
		Pane(2.46, 1.42, 4, 84);
		Pane(2.4, 1.75, 104, 150);
		Pane(1.32, 0.42, 38, 92);
		Pane(0.3, -0.62, 38, 92);
		// Exhaust, skids and their legs
		Rod(Under, Hot, FVector(-1.75, Side * 0.16, 0.98), FVector(-2.3, Side * 0.3, 1.12), 0.2, Metal);
		Add(Under, Hot, Drum, FVector(-2.31, Side * 0.303, 1.122), FVector(0.16, 0.16, 0.02), Black, FRotationMatrix::MakeFromZ(FVector(-0.55, Side * 0.14, 0.14)).Rotator());
		const double Foot = Side * 1.08;
		Rod(Under, Cool, FVector(-1.5, Foot, -1.75), FVector(1.75, Foot, -1.75), 0.08, Metal);
		Rod(Under, Cool, FVector(1.75, Foot, -1.75), FVector(2.2, Foot, -1.5), 0.08, Metal);
		Add(Under, Cool, Ball, FVector(1.75, Foot, -1.75), FVector(0.08), Metal);
		for (const double X : { 1.05, -0.85 })
		{
			Rod(Under, Cool, FVector(X, Side * 0.35, -0.86), FVector(X, Side * 0.85, -1.15), 0.075, Metal);
			Rod(Under, Cool, FVector(X, Side * 0.85, -1.15), FVector(X, Foot, -1.75), 0.075, Metal);
			Add(Under, Cool, Ball, FVector(X, Side * 0.85, -1.15), FVector(0.075), Metal);
		}
		Add(Under, Cool, Cube, FVector(-5, Side * 0.68, 0.6), FVector(0.5, 1.15, 0.05), White); // the tailplane
		Add(Under, Cool, Cube, FVector(-5.05, Side * 1.25, 0.6), FVector(0.6, 0.04, 0.5), Blue);
		UStaticMeshComponent* Lamp = Add(Under, Hot, Ball, FVector(-4.75, Side * 1.29, 0.6), FVector(0.12), FLinearColor::White);
		Glow(Lamp, TEXT("Lamp"), (Side < 0 ? FLinearColor(1, 0.02f, 0.01f) : FLinearColor(0.02f, 1, 0.15f)) * 60);
		Lights.Add(Lamp);
	}
	Add(Under, Cool, Cube, FVector(-6.75, 0, 1.25), FVector(0.55, 0.07, 1.25), Blue, FRotator(28, 0, 0)); // the fin, above and below
	Add(Under, Cool, Cube, FVector(-6.6, 0, 0.25), FVector(0.4, 0.06, 0.7), Blue, FRotator(-25, 0, 0));
	Rod(Under, Cool, FVector(-6.6, 0, 0), FVector(-7, 0, -0.12), 0.05, Metal);
	Rod(Under, Hot, FVector(-0.1, 0, 1.2), Hub, 0.13, Metal);
	MainRotor(Under, Hub, Turning);

	// The tail rotor stands on its side, on the left
	const FVector Tail(-6.6, -0.3, 0.72);
	Rod(Under, Hot, FVector(-6.6, 0, 0.7), Tail, 0.09, Metal);
	USceneComponent* Small = Axle(Under, Tail, FRotator(0, 0, 90), Turning, 3.1);
	for (const double Angle : { 0.0, 90.0 })
	{
		Add(Small, Cool, Cube, FVector::ZeroVector, FVector(1.7, 0.13, 0.02), Black, FRotator(0, Angle, 0))->SetCastShadow(false);
	}
	Glow(Add(Under, 0, Drum, Tail, FVector(1.72, 1.72, 0.004), Black, FRotator(0, 0, 90)), TEXT("Rotor"), FLinearColor(0.02f, 0.02f, 0.022f));

	UStaticMeshComponent* Behind = Add(Under, Hot, Ball, FVector(-7.1, 0, 1.75), FVector(0.11), FLinearColor::White);
	Glow(Behind, TEXT("Lamp"), FLinearColor(40, 40, 40));
	UStaticMeshComponent* Beacon = Add(Under, Hot, Ball, FVector(-1.4, 0, 1.33), FVector(0.12), FLinearColor::White);
	Glow(Beacon, TEXT("Lamp"), FLinearColor(50, 1, 0.5f));
	Lights.Append({ Behind, Beacon });
}

void Helicopter::Inside(USceneComponent* Under, FTurning& Turning)
{
	const int32 Warm = APlace::Wall;
	const FLinearColor Frame(0.02f, 0.022f, 0.025f), Lining(0.03f, 0.032f, 0.036f), Seat(0.035f, 0.03f, 0.025f);
	// A bar along the skin, a little within it
	const auto Bar = [&](TArray<FVector2D> Points, double Thick) // X and angle of each
	{
		for (int32 I = 0; I + 1 < Points.Num(); ++I)
		{
			const FVector From = Skin(Hull, Points[I].X, Points[I].Y, -0.02) - Eye, To = Skin(Hull, Points[I + 1].X, Points[I + 1].Y, -0.02) - Eye;
			Rod(Under, Warm, From, To, Thick, Frame);
			Add(Under, Warm, Ball, To, FVector(Thick), Frame);
		}
	};
	const auto Along = [](double Front, double Back, double Angle) { TArray<FVector2D> P; for (int32 I = 0; I <= 10; ++I) { P.Add({ FMath::Lerp(Front, Back, I / 10.0), Angle }); } return P; };
	const auto Across = [](double X, double From, double To) { TArray<FVector2D> P; for (int32 I = 0; I <= 12; ++I) { P.Add({ X, FMath::Lerp(From, To, I / 12.0) }); } return P; };
	Bar(Along(2.55, 1.38, 0), 0.045);         // between the two windscreens
	for (const double Side : { -1.0, 1.0 })
	{
		Bar(Across(1.38, 0, Side * 180), 0.06); // round the front of the doors
		Bar(Along(2.55, 0.3, Side * 96), 0.05); // below the windscreen and the doors
		Bar(Along(2.5, 1.38, Side * 152), 0.045);
		Bar(Across(0.36, 0, Side * 180), 0.07);
	}
	Loft(Under, Warm, Hull, 2.6, 1.38, 152, 208, 0, Lining, Eye, true);  // the keel
	Loft(Under, Warm, Hull, 1.38, -0.5, 96, 264, 0, Lining, Eye, true);  // the lower doors and the floor
	Loft(Under, Warm, Hull, 1.38, -0.5, -36, 36, 0, Lining, Eye, true);  // the roof
	Add(Under, Warm, Cube, FVector(-0.45, 0, -0.05) - Eye, FVector(0.04, 1.8, 1.8), Lining); // behind the seats
	Add(Under, Warm, Cube, FVector(1.1, 0, -0.78) - Eye, FVector(1.5, 1.3, 0.04), Lining);
	for (const double Y : { -0.42, 0.42 })
	{
		Add(Under, Warm, Cube, FVector(0.85, Y, -0.42) - Eye, FVector(0.5, 0.46, 0.14), Seat);
		if (Y < 0) // one's own can't be seen
		{
			Add(Under, Warm, Cube, FVector(0.56, Y, 0) - Eye, FVector(0.12, 0.46, 0.8), Seat, FRotator(8, 0, 0));
			Add(Under, Warm, Cube, FVector(0.5, Y, 0.5) - Eye, FVector(0.1, 0.26, 0.2), Seat, FRotator(8, 0, 0));
		}
		// The cyclic before each seat, and the collective on its left
		Rod(Under, Warm, FVector(1.5, Y, -0.78) - Eye, FVector(1.36, Y, -0.3) - Eye, 0.03, Metal);
		Rod(Under, Warm, FVector(1.36, Y, -0.32) - Eye, FVector(1.37, Y, -0.17) - Eye, 0.045, Black);
		Rod(Under, Warm, FVector(0.6, Y - 0.29, -0.55) - Eye, FVector(1.1, Y - 0.29, -0.3) - Eye, 0.035, Metal);
		Rod(Under, Warm, FVector(1.03, Y - 0.29, -0.335) - Eye, FVector(1.2, Y - 0.29, -0.25) - Eye, 0.05, Black);
	}
	Rod(Under, Warm, FVector(1.95, 0.1, -0.1) - Eye, FVector(1.75, 0.05, -0.8) - Eye, 0.3, Lining); // what the panel stands on
	// Nothing here casts a shadow, so the sun would shine through the roof: only the light of the sky gets in
	TArray<USceneComponent*> All;
	Under->GetChildrenComponents(true, All);
	for (USceneComponent* One : All)
	{
		if (UPrimitiveComponent* Part = Cast<UPrimitiveComponent>(One))
		{
			Part->SetLightingChannels(false, false, true);
		}
	}
	MainRotor(Under, Hub - Eye, Turning);
}

// ----- The panel -----

UStaticMeshComponent* FInstruments::Mark(USceneComponent* Under, const TCHAR* Shape, const FVector& At, const FVector& Metres, UMaterialInstanceDynamic* Colour, const FRotator& Turn)
{
	UStaticMeshComponent* Component = NewObject<UStaticMeshComponent>(Under->GetOwner());
	Component->SetStaticMesh(LoadObject<UStaticMesh>(nullptr, Shape));
	Component->SetMaterial(0, Colour); // one for all, so that they are drawn together
	Component->SetCollisionEnabled(ECollisionEnabled::NoCollision);
	Component->SetCustomDepthStencilValue(APlace::Vehicle); // a thermal camera sees the lit figures as warm
	Component->SetupAttachment(Under);
	Component->SetRelativeLocationAndRotation(At * 100, Turn);
	Component->SetRelativeScale3D(Metres);
	Component->RegisterComponent();
	return Component;
}

USceneComponent* FInstruments::Dial(const FVector2D& At, double Wide, FDial& Dial, int32 Ticks)
{
	const auto Middle = [this](USceneComponent* Under, const FVector& Where)
	{
		USceneComponent* New = NewObject<USceneComponent>(Under->GetOwner());
		New->SetupAttachment(Under);
		New->SetRelativeLocation(Where * 100);
		New->RegisterComponent();
		return New;
	};
	// Its X goes up the panel, its Y to the right, and Z towards the pilot
	USceneComponent* Face = Middle(Panel, FVector(At.X, At.Y, 0));
	Add(Face, APlace::Wall, Drum, FVector(0, 0, 0.004), FVector(Wide, Wide, 0.008), FLinearColor(0.004f, 0.004f, 0.005f))->SetLightingChannels(false, false, true);
	Dial.Needle = Middle(Face, FVector(0, 0, 0.012));
	for (int32 I = 0; I < Ticks; ++I)
	{
		const double Angle = 360.0 * I / Ticks;
		const FVector Way = FRotator(0, Angle, 0).Vector();
		Mark(Face, Cube, Way * Wide * 0.44 + FVector(0, 0, 0.01), FVector(Wide * 0.07, 0.003, 0.001), White, FRotator(0, Angle, 0));
	}
	const double Tall = Wide * 0.17, Broad = Wide * 0.1, Thin = 0.0035;
	for (int32 Figure = 0; Figure < 3; ++Figure)
	{
		const FVector Of(-Wide * 0.2, (Figure - 1) * Broad * 1.6, 0.01);
		// Top, top right, bottom right, bottom, bottom left, top left and middle, as is usual
		const double Up[] = { 0.5, 0.25, -0.25, -0.5, -0.25, 0.25, 0 }, Right[] = { 0, 0.5, 0.5, 0, -0.5, -0.5, 0 };
		for (int32 B = 0; B < 7; ++B)
		{
			const bool bLevel = Right[B] == 0;
			Dial.Bars.Add(Mark(Face, Cube, Of + FVector(Up[B] * Tall, Right[B] * Broad, 0), bLevel ? FVector(Thin, Broad, 0.001) : FVector(Tall / 2, Thin, 0.001), Green));
		}
	}
	return Face;
}

void FInstruments::Build(USceneComponent* Under, const FVector& At, bool bFlies, double Full)
{
	Round = Full;
	const double Wide = bFlies ? 0.82 : 0.63, Shift = bFlies ? 0 : 0.095; // without the height it is narrower
	UMaterialInterface* Lamp = LoadObject<UMaterialInterface>(nullptr, TEXT("/Game/Look/Lamp.Lamp"), nullptr, LOAD_NoWarn);
	if (!Lamp)
	{
		return;
	}
	White = UMaterialInstanceDynamic::Create(Lamp, Under->GetOwner());
	Green = UMaterialInstanceDynamic::Create(Lamp, Under->GetOwner());
	// It leans back a little. X up along it, Y right, Z towards the pilot
	Panel = NewObject<USceneComponent>(Under->GetOwner());
	Panel->SetupAttachment(Under);
	const FVector Facing = FVector(-1, 0, 0.45).GetSafeNormal();
	Panel->SetRelativeLocationAndRotation(At * 100, FRotationMatrix::MakeFromZY(Facing, FVector::RightVector).Rotator());
	Panel->RegisterComponent();
	const FLinearColor Matt(0.012f, 0.012f, 0.014f);
	for (UStaticMeshComponent* One : { Add(Panel, APlace::Wall, Cube, FVector(0, 0, -0.04), FVector(0.2, Wide, 0.08), Matt),
		Add(Panel, APlace::Wall, Cube, FVector(0.105, 0, 0.02), FVector(0.015, Wide + 0.04, 0.16), Matt) }) // the shade above it
	{
		One->SetLightingChannels(false, false, true);
	}
	Dial(FVector2D(0, 0.31 - Shift), 0.17, Speed, 12);
	if (bFlies)
	{
		Dial(FVector2D(0, 0.115), 0.17, Height, 10);
	}
	Dial(FVector2D(0, bFlies ? -0.08 : 0.02), 0.17, Heading, 12);
	for (FDial* One : { &Speed, &Height })
	{
		if (!One->Needle)
		{
			continue;
		}
		Mark(One->Needle, Cube, FVector(0.032, 0, 0), FVector(0.07, 0.005, 0.001), White);
	}
	// The compass has an arrow to the north
	Mark(Heading.Needle, Cube, FVector(0.036, 0, 0), FVector(0.05, 0.004, 0.001), Green);
	Mark(Heading.Needle, Cube, FVector(0.06, 0, 0), FVector(0.014, 0.014, 0.001), Green, FRotator(0, 45, 0));
	// The map: the way ahead is up, and its edge is about 40 m away
	Map = NewObject<USceneComponent>(Under->GetOwner());
	Map->SetupAttachment(Panel);
	Map->SetRelativeLocation(FVector(0, bFlies ? -29 : -19, 0.6));
	Map->RegisterComponent();
	Add(Map, APlace::Wall, Cube, FVector::ZeroVector, FVector(0.17, 0.18, 0.008), FLinearColor(0.004f, 0.008f, 0.01f))->SetLightingChannels(false, false, true);
	Mark(Map, Cube, FVector(0.006, 0, 0.006), FVector(0.02, 0.004, 0.001), White);
	Mark(Map, Cube, FVector(0, 0, 0.006), FVector(0.004, 0.018, 0.001), White);
	for (int32 I = 0; I < 24; ++I) // 25 m around
	{
		const double Angle = 15.0 * I;
		Mark(Map, Cube, FRotator(0, Angle, 0).Vector() * 0.05 + FVector(0, 0, 0.005), FVector(0.0015, 0.005, 0.001), White, FRotator(0, Angle, 0));
	}
	for (int32 I = 0; I < 3; ++I)
	{
		Blips.Add(Mark(Map, Drum, FVector(0, 0, 0.007), FVector(0.013, 0.013, 0.001), Green));
	}
}

void FInstruments::Write(FDial& Dial, int32 Number)
{
	constexpr uint8 Shapes[] = { 0x3f, 0x06, 0x5b, 0x4f, 0x66, 0x6d, 0x7d, 0x07, 0x7f, 0x6f };
	Number = FMath::Clamp(Number, 0, 999);
	const int32 Figures[] = { Number / 100, Number / 10 % 10, Number % 10 };
	for (int32 Figure = 0; Figure < 3; ++Figure)
	{
		const bool bBlank = (Figure == 0 && Number < 100) || (Figure == 1 && Number < 10);
		for (int32 B = 0; B < 7; ++B)
		{
			Dial.Bars[Figure * 7 + B]->SetVisibility(!bBlank && (Shapes[Figures[Figure]] >> B & 1));
		}
	}
}

void FInstruments::Show(const AVehicle& Own, const TMap<FString, TObjectPtr<AVehicle>>& All, const APlace& Place, double Dark)
{
	if (!Panel)
	{
		return;
	}
	if (Dark != Lit)
	{
		Lit = Dark; // dimmed at night, as the pilot has to see out
		White->SetVectorParameterValue(TEXT("Color"), FLinearColor(1.1f, 1.1f, 1.05f) * static_cast<float>(FMath::Lerp(1.0, 0.12, Dark)));
		Green->SetVectorParameterValue(TEXT("Color"), FLinearColor(0.15f, 1.6f, 0.4f) * static_cast<float>(FMath::Lerp(1.0, 0.12, Dark)));
	}
	double Lat, Lng, High;
	Place.Whereabouts(Own.GetActorLocation(), Lat, Lng, High);
	Slow = FMath::Lerp(Slow, Own.Going().Size2D() / 100, 1 - FMath::Exp(-Own.GetWorld()->GetDeltaSeconds() / 0.5));
	const double Fast = Slow, Yaw = Own.GetActorRotation().Yaw, North = FRotator::ClampAxis(Yaw + 90);
	Speed.Needle->SetRelativeRotation(FRotator(0, FMath::Min(Fast / Round, 1.0) * 360, 0));
	if (Height.Needle)
	{
		Height.Needle->SetRelativeRotation(FRotator(0, FMath::Max(High, 0.0) * 3.6, 0)); // 100 m once round
		Write(Height, FMath::RoundToInt32(High));
	}
	Heading.Needle->SetRelativeRotation(FRotator(0, -North, 0));
	Write(Speed, FMath::RoundToInt32(Fast));
	Write(Heading, FMath::RoundToInt32(North) % 360);
	int32 Used = 0;
	for (const auto& [Id, Other] : All)
	{
		if (Other && Other->IsWingman() && Blips.IsValidIndex(Used))
		{
			const FVector To = FRotator(0, Yaw, 0).UnrotateVector(Other->GetActorLocation() - Own.GetActorLocation()) / 100;
			const FVector2D On = (FVector2D(To) * 0.002).ClampAxes(-0.075, 0.075);
			Blips[Used]->SetVisibility(true);
			Blips[Used++]->SetRelativeLocation(FVector(On.X, On.Y, 0.007) * 100);
		}
	}
	for (; Used < Blips.Num(); ++Used)
	{
		Blips[Used]->SetVisibility(false);
	}
}
