#include "Seat.h"

#include "CollisionQueryParams.h"
#include "Engine/World.h"
#include "Driven.h"
#include "Jet.h"
#include "Place.h"
#include "Vehicle.h"

EView FSeat::Named(const FString& Name)
{
	return Name == TEXT("chase") ? EView::Chase : Name == TEXT("cockpit") ? EView::Cockpit : Name == TEXT("down") ? EView::Down : EView::Nose;
}

void FSeat::Sit(EView View, const FTurn& Turn, const AVehicle& Vehicle, const APlace* Place, double Seconds)
{
	// Turns come some ten times a second. Without gliding from one to the next the picture would go in steps
	if (!bSat || View != Was)
	{
		Now = Turn;
		bSat = true;
		Was = View;
	}
	const double Fresh = 1 - FMath::Exp(-Seconds / 0.06);
	Now.Tilt += (Turn.Tilt - Now.Tilt) * Fresh;
	Now.Pan += FMath::FindDeltaAngleDegrees(Now.Pan, Turn.Pan) * Fresh;
	Now.Zoom *= FMath::Pow(FMath::Clamp(Turn.Zoom, 1.0, 8.0) / Now.Zoom, Fresh);
	const double Tilt = Now.Tilt;
	const FVector At = Vehicle.GetActorLocation();
	const double Points = Vehicle.GetActorRotation().Yaw;
	const bool bAir = Vehicle.Kind() == FAttitude::Air, bHelicopter = Vehicle.Kind() == FAttitude::Helicopter, bJet = Vehicle.Kind() == FAttitude::Jet;
	const bool bDriven = Vehicle.IsCrewed() && !bHelicopter && !bJet;
	const FRotator Slope = Vehicle.Slope();
	Field = 70;
	Near = 0;
	bOwnShown = false;
	if (View != EView::Chase)
	{
		bFollowing = false;
	}
	if (View == EView::Cockpit && bAir)
	{
		// A drone's first-person camera, fixed to the front of its frame: the picture tips and rolls with the drone, and has a
		// little of the rotors in its upper corners. It looks up a bit, so as to look ahead when the drone leans into its flight
		const FQuat Frame = (FRotator(0, Points, 0).Quaternion() * Vehicle.Lean().Quaternion());
		Eye = At + Frame.RotateVector(FVector(30, 0, -9));
		Way = (Frame * FRotator(8 - (Tilt - 25), FMath::Clamp(FRotator::NormalizeAxis(Now.Pan), -120.0, 120.0), 0).Quaternion()).Rotator();
		Cabin = Way;
		Field = 105;
		Near = 90;
		bOwnShown = true;
	}
	else if (View == EView::Cockpit && bJet)
	{
		// All the way with it: at 60 degrees of bank a level picture would make no sense. A jet without a crew has a camera in its nose
		const FQuat Frame = FRotator(0, Points, 0).Quaternion() * Vehicle.Lean().Quaternion();
		Eye = At + Frame.RotateVector((Vehicle.IsCrewed() ? Jet::Eye : Jet::Nose) * 100);
		Cabin = Frame.Rotator();
		Way = (Frame * FRotator(-2 - (Tilt - 25), FMath::Clamp(FRotator::NormalizeAxis(Now.Pan), -140.0, 140.0), 0).Quaternion()).Rotator();
		Field = 85;
		Near = Vehicle.IsCrewed() ? 420 : 0;
	}
	else if (View == EView::Cockpit)
	{
		// The pilot leans with the cockpit, but less than the vehicle does, and holds the head a little straighter still
		const FRotator Lean = Vehicle.Lean();
		Cabin = FRotator(Slope.Pitch + 0.4 * Lean.Pitch, Points, Slope.Roll + 0.6 * Lean.Roll);
		// The head turns in the cockpit, which stays as it is
		const double Side = FMath::Clamp(FRotator::NormalizeAxis(Now.Pan), -120.0, 120.0);
		Way = (FRotator(0.8 * Cabin.Pitch, Points, 0.8 * Cabin.Roll).Quaternion() * FRotator(-2 - (Tilt - 25), Side, 0).Quaternion()).Rotator();
		Eye = At + FRotator(Slope.Pitch, Points, Slope.Roll).RotateVector(bHelicopter ? Helicopter::Eye * 100 : bDriven ? Driven::Eye(Vehicle.Kind()) * 100 : Vehicle.Kind() == FAttitude::Water ? FVector(40, 0, 190) : FVector(200, -40, 200));
		Field = 90;
		Near = bHelicopter ? 560 : 450;
	}
	else if (View == EView::Chase)
	{
		// Gliding after it, and round it when it turns
		const double Full = bAir ? 500 : bJet ? 2300 : bHelicopter ? 2000 : bDriven ? 1400 : 1300;
		if (!bFollowing || FVector::Dist(Behind, At) > 5000)
		{
			Behind = At;
			Yaw = Points;
			Rope = Full;
			bFollowing = true;
		}
		Behind = FMath::Lerp(At, Behind, FMath::Exp(-Seconds / 0.12));
		Yaw += FMath::FindDeltaAngleDegrees(Yaw, Points) * (1 - FMath::Exp(-Seconds / 0.35));
		// Not through a wall or a tree: closer at once, and back again slowly
		FCollisionQueryParams Look;
		Look.bTraceComplex = true;
		const auto Backwards = [&](double Up) { return -FRotator(-FMath::Clamp(14 + Tilt - 25 + Up, 2.0, 75.0), Yaw + Now.Pan, 0).Vector(); };
		const auto Free = [&](const FVector& Way)
		{
			FHitResult Hit;
			return Vehicle.GetWorld()->LineTraceSingleByChannel(Hit, Behind + FVector(0, 0, bDriven ? 150 : 0) + Way * 60, Behind + Way * (Full + 40), ECC_Visibility, Look) ? 60 + Hit.Distance - 40 : Full;
		};
		// A boat or a truck is too long for the camera to come very close: it goes up over what is behind it
		double Up = 0;
		while (bDriven && Up < 60 && Free(Backwards(Up)) < 600)
		{
			Up += 15;
		}
		Raise = FMath::Lerp(Up, Raise, FMath::Exp(-Seconds / 0.25));
		const FVector Back = Backwards(Raise);
		const double Clear = FMath::Max(bDriven ? 450.0 : 120.0, Free(Back));
		Rope = FMath::Min(Clear, FMath::Lerp(Full, Rope, FMath::Exp(-Seconds / 0.6)));
		Eye = Behind + Back * Rope;
		if (Place)
		{
			Eye.Z = FMath::Max(Eye.Z, Place->GroundAt(Eye.X, Eye.Y) + 50);
		}
		Way = (Behind + FVector(0, 0, 0.12 * Rope) - Eye).Rotation();
		if (bDriven)
		{
			// Lower than the camera can go it looks up instead, to the drones above
			Way.Pitch += FMath::Clamp(13 - Tilt, 0.0, 60.0);
			Field = 90;
		}
		if (bJet)
		{
			Way.Roll = 0.3 * Vehicle.Lean().Roll;
		}
		Near = Full + (bAir ? 150 : bJet ? 900 : bHelicopter ? 800 : 500);
		bOwnShown = true;
	}
	else
	{
		// HARIS has the others at the height of the ground or the water, so theirs stands up on them
		const FVector Mount = bAir ? FVector::ZeroVector : bHelicopter ? Helicopter::Camera * 100 : bJet ? Jet::Camera * 100 : FVector(150, 0, Vehicle.Kind() == FAttitude::Water ? 220 : 230);
		Eye = At + FRotator(0, Points, 0).RotateVector(Mount);
		// The one that looks down can look up to 50 degrees ahead of that
		Way = FRotator(View == EView::Down ? -90 + 2 * FMath::Clamp(25 - Tilt, 0.0, 25.0) : -Tilt, Points + Now.Pan, 0);
	}
	Field = FMath::RadiansToDegrees(2 * FMath::Atan(FMath::Tan(FMath::DegreesToRadians(Field / 2)) / Now.Zoom));
}

void FSeat::Perch(const FVector& On, const FRotator& Looks, double Zoom, double Seconds)
{
	Now.Zoom *= FMath::Pow(FMath::Clamp(Zoom, 1.0, 30.0) / Now.Zoom, 1 - FMath::Exp(-Seconds / 0.25));
	Eye = On;
	Way = Looks;
	Near = 0;
	bOwnShown = false;
	Field = FMath::RadiansToDegrees(2 * FMath::Atan(FMath::Tan(FMath::DegreesToRadians(35.0)) / Now.Zoom));
}
